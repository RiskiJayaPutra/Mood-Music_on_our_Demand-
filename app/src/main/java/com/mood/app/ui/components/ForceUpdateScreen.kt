package com.mood.app.ui.components

import com.mood.app.ui.navigation.MoodBackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.mood.app.R
import com.mood.app.domain.model.AppUpdateDownloadState
import com.mood.app.domain.model.AppUpdateStatus
import com.mood.app.ui.motion.LocalReducedMotion
import com.mood.app.ui.theme.ForceMonochromeDarkContent
import java.util.Locale

/**
 * Full-screen non-dismissible mandatory update gate styled in MOOD's governed monochrome dark theme.
 * Supports in-app APK downloading with live progress and SHA-256 verification.
 */
@Composable
fun ForceUpdateScreen(
    update: AppUpdateStatus.UpdateAvailable,
    isRechecking: Boolean,
    downloadState: AppUpdateDownloadState = AppUpdateDownloadState.Idle,
    onDownloadUpdate: () -> Unit,
    onCancelDownload: () -> Unit = {},
    onInstallApk: (String) -> Unit = {},
    onOpenInstallSettings: () -> Unit = {},
    onOpenBrowserFallback: () -> Unit = {},
    onRecheck: () -> Unit,
) {
    // Prevent bypassing mandatory update via hardware/gesture back.
    MoodBackHandler(enabled = true) {}

    ForceMonochromeDarkContent {
        val cs = MaterialTheme.colorScheme
        val displayTitle = update.title.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.cmp_update_force_default_title, update.latestVersionName)
        val displayMessage = update.message.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.cmp_update_force_default_message)
        val releaseNoteItems = remember(update.releaseNotes) {
            parseReleaseNoteItems(update.releaseNotes)
        }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = cs.background,
            contentColor = cs.onBackground,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(cs.background)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 440.dp)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(modifier = Modifier.height(12.dp))

                    Surface(
                        shape = CircleShape,
                        color = cs.surface,
                        border = BorderStroke(1.5.dp, cs.onBackground.copy(alpha = 0.22f)),
                        modifier = Modifier.size(80.dp),
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_launcher_monochrome),
                                contentDescription = stringResource(R.string.cmp_update_logo_cd),
                                contentScale = ContentScale.Fit,
                                colorFilter = ColorFilter.tint(cs.onBackground),
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(CircleShape),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = cs.surfaceVariant,
                        border = BorderStroke(1.dp, cs.onBackground.copy(alpha = 0.24f)),
                    ) {
                        Text(
                            text = stringResource(R.string.cmp_update_mandatory_badge),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.6.sp,
                            ),
                            color = cs.onBackground,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontWeight = FontWeight.Bold,
                        ),
                        color = cs.onBackground,
                        textAlign = TextAlign.Center,
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = cs.surface,
                        border = BorderStroke(1.dp, cs.outline),
                    ) {
                        Text(
                            text = stringResource(
                                R.string.cmp_update_version_transition,
                                update.currentVersionName,
                                update.latestVersionName,
                            ),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.4.sp,
                            ),
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = displayMessage,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            lineHeight = 22.sp,
                        ),
                        color = cs.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )

                    if (releaseNoteItems.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(20.dp))

                        ReleaseNotesCard(
                            versionName = update.latestVersionName,
                            items = releaseNoteItems,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    if (downloadState !is AppUpdateDownloadState.Idle) {
                        Spacer(modifier = Modifier.height(18.dp))
                        UpdateDownloadProgressCard(
                            downloadState = downloadState,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Spacer(modifier = Modifier.height(22.dp))

                    when (downloadState) {
                        is AppUpdateDownloadState.Idle -> {
                            Button(
                                onClick = onDownloadUpdate,
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = cs.primary,
                                    contentColor = cs.onPrimary,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SystemUpdate,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = stringResource(R.string.cmp_update_download_now),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                            }
                        }

                        is AppUpdateDownloadState.Downloading -> {
                            OutlinedButton(
                                onClick = onCancelDownload,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, cs.outline),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = cs.onSurface,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.cmp_action_cancel_download),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }

                        is AppUpdateDownloadState.Verifying -> {
                            Button(
                                onClick = {},
                                enabled = false,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 54.dp),
                            ) {
                                Text(stringResource(R.string.cmp_update_verifying_button))
                            }
                        }

                        is AppUpdateDownloadState.ReadyToInstall -> {
                            Button(
                                onClick = { onInstallApk(downloadState.apkFilePath) },
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = cs.primary,
                                    contentColor = cs.onPrimary,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.InstallMobile,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = stringResource(R.string.cmp_update_install_now),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                            }
                        }

                        is AppUpdateDownloadState.NeedsInstallPermission -> {
                            Button(
                                onClick = onOpenInstallSettings,
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = cs.primary,
                                    contentColor = cs.onPrimary,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Security,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = stringResource(R.string.cmp_update_allow_install),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = { onInstallApk(downloadState.apkFilePath) },
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, cs.outline),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                            ) {
                                Text(stringResource(R.string.cmp_update_already_allowed_install))
                            }
                        }

                        is AppUpdateDownloadState.Error -> {
                            Button(
                                onClick = onDownloadUpdate,
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = cs.primary,
                                    contentColor = cs.onPrimary,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.cmp_update_retry_download),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                            }
                            if (downloadState.fallbackUrl.isNotBlank()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                OutlinedButton(
                                    onClick = onOpenBrowserFallback,
                                    shape = RoundedCornerShape(16.dp),
                                    border = BorderStroke(1.dp, cs.outline),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.OpenInBrowser,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.cmp_update_download_via_browser))
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedButton(
                        onClick = onRecheck,
                        enabled = !isRechecking && downloadState !is AppUpdateDownloadState.Downloading &&
                            downloadState !is AppUpdateDownloadState.Verifying,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, cs.outline),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = cs.onSurface,
                            disabledContentColor = cs.onSurfaceVariant,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        if (isRechecking) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = cs.onSurface,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.cmp_update_rechecking),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.cmp_update_recheck),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                }
            }
        }
    }
}

/**
 * Clean, dismissible Material 3 update card dialog presented for non-mandatory releases.
 * Features a top-right close (`X`) button, version transition pill, structured bullet release
 * notes, live in-app APK download progress with SHA-256 verification, and clear action buttons.
 */
@Composable
fun OptionalUpdateDialog(
    update: AppUpdateStatus.UpdateAvailable,
    downloadState: AppUpdateDownloadState = AppUpdateDownloadState.Idle,
    onDownloadUpdate: () -> Unit,
    onCancelDownload: () -> Unit = {},
    onInstallApk: (String) -> Unit = {},
    onOpenInstallSettings: () -> Unit = {},
    onOpenBrowserFallback: () -> Unit = {},
    onDismiss: () -> Unit,
    onSkipThisVersion: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val dialogTitle = update.title.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.cmp_update_optional_default_title)
    val dialogMessage = update.message.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.cmp_update_optional_default_message, update.latestVersionName)
    val releaseNoteItems = remember(update.releaseNotes) {
        parseReleaseNoteItems(update.releaseNotes)
    }
    val isVerifying = downloadState is AppUpdateDownloadState.Verifying
    val isDownloading = downloadState is AppUpdateDownloadState.Downloading
    val isBusy = isDownloading || isVerifying

    val handleCloseClick: () -> Unit = {
        if (isDownloading) {
            onCancelDownload()
        }
        if (!isVerifying) {
            onDismiss()
        }
    }

    Dialog(
        onDismissRequest = {
            if (!isBusy) onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !isBusy,
            dismissOnClickOutside = !isBusy,
        ),
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            shape = RoundedCornerShape(24.dp),
            color = cs.surface,
            contentColor = cs.onSurface,
            tonalElevation = 6.dp,
            shadowElevation = 12.dp,
            border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.45f)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Header: icon badge + title + version transition pill + top-right X close button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = cs.primary.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.28f)),
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.SystemUpdate,
                                contentDescription = null,
                                tint = cs.primary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(top = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = dialogTitle,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                            ),
                            color = cs.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = cs.primary.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.25f)),
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.cmp_update_version_transition,
                                    update.currentVersionName,
                                    update.latestVersionName,
                                ),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.3.sp,
                                ),
                                color = cs.primary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }

                    IconButton(
                        onClick = handleCloseClick,
                        enabled = !isVerifying,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = cs.surfaceVariant.copy(alpha = 0.72f),
                            modifier = Modifier.size(32.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.cmp_update_close_cd),
                                    tint = if (isVerifying) {
                                        cs.onSurfaceVariant.copy(alpha = 0.38f)
                                    } else {
                                        cs.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }

                // Summary message
                Text(
                    text = dialogMessage,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        lineHeight = 21.sp,
                    ),
                    color = cs.onSurfaceVariant,
                )

                // Structured release notes card
                if (releaseNoteItems.isNotEmpty()) {
                    ReleaseNotesCard(
                        versionName = update.latestVersionName,
                        items = releaseNoteItems,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // Live download / verify / error progress card
                if (downloadState !is AppUpdateDownloadState.Idle) {
                    UpdateDownloadProgressCard(
                        downloadState = downloadState,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // Action footer
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (downloadState) {
                        is AppUpdateDownloadState.Idle -> {
                            Button(
                                onClick = onDownloadUpdate,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SystemUpdate,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.cmp_update_now),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(
                                    onClick = onDismiss,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.cmp_action_later),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (onSkipThisVersion != null) {
                                    TextButton(
                                        onClick = onSkipThisVersion,
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp),
                                    ) {
                                        Text(
                                            text = stringResource(
                                                R.string.cmp_update_skip_version,
                                                update.latestVersionName,
                                            ),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }

                        is AppUpdateDownloadState.Downloading -> {
                            OutlinedButton(
                                onClick = onCancelDownload,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, cs.outline),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.cmp_action_cancel_download))
                            }
                        }

                        is AppUpdateDownloadState.Verifying -> {
                            Button(
                                onClick = {},
                                enabled = false,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                            ) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.cmp_update_verifying_button))
                            }
                        }

                        is AppUpdateDownloadState.ReadyToInstall -> {
                            Button(
                                onClick = { onInstallApk(downloadState.apkFilePath) },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.InstallMobile,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.cmp_update_install_now),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                            }
                        }

                        is AppUpdateDownloadState.NeedsInstallPermission -> {
                            Button(
                                onClick = onOpenInstallSettings,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Security,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.cmp_update_allow_install),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                            }
                            OutlinedButton(
                                onClick = { onInstallApk(downloadState.apkFilePath) },
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, cs.outline),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.cmp_update_already_allowed_install))
                            }
                        }

                        is AppUpdateDownloadState.Error -> {
                            Button(
                                onClick = onDownloadUpdate,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.cmp_update_retry_download),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                            }
                            if (downloadState.fallbackUrl.isNotBlank()) {
                                OutlinedButton(
                                    onClick = onOpenBrowserFallback,
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, cs.outline),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.OpenInBrowser,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.cmp_update_download_via_browser))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal data class ReleaseNoteItem(
    val heading: String? = null,
    val body: String,
)

private val LEADING_BULLET_REGEX = Regex("^[-•*\\s]+")

/**
 * Parses newline-separated changelog notes into structured [ReleaseNoteItem] entries,
 * extracting optional bold headings (`"Judul: penjelasan"`) for clean scannable cards.
 */
internal fun parseReleaseNoteItems(rawNotes: String): List<ReleaseNoteItem> {
    if (rawNotes.isBlank()) return emptyList()
    return rawNotes.lines()
        .map { it.trim().replace(LEADING_BULLET_REGEX, "").trim() }
        .filter { it.isNotEmpty() }
        .map { cleaned ->
            val colonIdx = cleaned.indexOf(':')
            if (colonIdx in 2..48 && colonIdx < cleaned.lastIndex) {
                val head = cleaned.substring(0, colonIdx).trim()
                val tail = cleaned.substring(colonIdx + 1).trim()
                if (head.isNotEmpty() && tail.isNotEmpty()) {
                    ReleaseNoteItem(heading = head, body = tail)
                } else {
                    ReleaseNoteItem(body = cleaned)
                }
            } else {
                ReleaseNoteItem(body = cleaned)
            }
        }
}

@Composable
private fun ReleaseNotesCard(
    versionName: String,
    items: List<ReleaseNoteItem>,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cs.surfaceVariant.copy(alpha = 0.48f),
        border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.45f)),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
        ) {
            Text(
                text = stringResource(R.string.cmp_update_whats_new, versionName),
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
                color = cs.onSurface,
            )

            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(color = cs.outline.copy(alpha = 0.45f))
            Spacer(modifier = Modifier.height(10.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 210.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items.forEach { item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 6.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(cs.primary),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            if (!item.heading.isNullOrBlank()) {
                                Text(
                                    text = item.heading,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = cs.onSurface,
                                )
                            }
                            Text(
                                text = item.body,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    lineHeight = 18.sp,
                                ),
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateDownloadProgressCard(
    downloadState: AppUpdateDownloadState,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cs.surfaceVariant.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.7f)),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (downloadState) {
                is AppUpdateDownloadState.Downloading -> {
                    val downloadingText = if (downloadState.percent >= 0) {
                        stringResource(R.string.cmp_update_downloading_percent, downloadState.percent)
                    } else {
                        stringResource(R.string.cmp_update_downloading_indeterminate)
                    }
                    val sizeLabel = if (downloadState.totalBytes > 0L) {
                        "${formatUpdateMb(downloadState.downloadedBytes)} / ${formatUpdateMb(downloadState.totalBytes)}"
                    } else {
                        formatUpdateMb(downloadState.downloadedBytes)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = downloadingText,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = cs.onSurface,
                        )
                        Text(
                            text = sizeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    if (downloadState.percent >= 0) {
                        // MOT-011: smooth animated APK download progress bar
                        val reducedMotion = LocalReducedMotion.current
                        val animatedProgress by animateFloatAsState(
                            targetValue = (downloadState.percent / 100f).coerceIn(0f, 1f),
                            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 220),
                            label = "ForceUpdateDownloadProgress",
                        )
                        MoodLinearProgressBar(
                            progress = { animatedProgress },
                            height = 6.dp,
                        )
                    } else {
                        MoodLinearProgressBar(
                            progress = null,
                            height = 6.dp,
                        )
                    }
                }

                is AppUpdateDownloadState.Verifying -> {
                    Text(
                        text = stringResource(R.string.cmp_update_verifying_security),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = cs.onSurface,
                    )
                    MoodLinearProgressBar(
                        progress = null,
                        height = 6.dp,
                    )
                }

                is AppUpdateDownloadState.ReadyToInstall -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.cmp_update_verified_ready),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurface,
                        )
                    }
                }

                is AppUpdateDownloadState.NeedsInstallPermission -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.cmp_update_install_permission_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurface,
                        )
                    }
                }

                is AppUpdateDownloadState.Error -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = cs.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = downloadState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                        )
                    }
                }

                is AppUpdateDownloadState.Idle -> Unit
            }
        }
    }
}

private fun formatUpdateMb(bytes: Long): String {
    if (bytes <= 0L) return "0.0 MB"
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}
